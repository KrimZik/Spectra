package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class FrequencyBandIndexTest {
    @Test
    void deterministicOverlapAndUpdates() {
        FrequencyBandIndex<Object> index = new FrequencyBandIndex<>();
        Object carrier = new Object();
        Object wide = new Object();
        index.put(carrier, 915_000_000, 915_000_000);
        index.put(wide, 914_950_000, 915_050_000);
        ArrayList<Object> matches = new ArrayList<>();
        index.forEachOverlapping(915_010_000, 915_020_000, matches::add);
        assertEquals(1, matches.size());
        assertSame(wide, matches.getFirst());
        index.put(wide, 920_000_000, 920_001_000);
        matches.clear();
        index.forEachOverlapping(915_010_000, 915_020_000, matches::add);
        assertEquals(0, matches.size());
        index.remove(carrier);
        index.remove(wide);
        assertEquals(0, index.size());
    }

    @Test
    void randomizedInsertRemovalAndQueryMatchBruteForce() {
        Random random = new Random(0x5EEDB00DL);
        FrequencyBandIndex<Object> index = new FrequencyBandIndex<>();
        IdentityHashMap<Object, double[]> entries = new IdentityHashMap<>();
        ArrayList<Object> keys = new ArrayList<>();
        for (int iteration = 0; iteration < 3000; iteration++) {
            if (!keys.isEmpty() && random.nextInt(4) == 0) {
                Object removed = keys.remove(random.nextInt(keys.size()));
                index.remove(removed);
                entries.remove(removed);
            } else {
                Object key = new Object();
                double low = random.nextDouble() * 10_000.0;
                double high = low + random.nextDouble() * 500.0;
                entries.put(key, new double[]{low, high});
                keys.add(key);
                index.put(key, low, high);
            }
            if (iteration % 19 != 0) continue;
            double low = random.nextDouble() * 10_000.0;
            double high = low + random.nextDouble() * 500.0;
            IdentityHashMap<Object, Boolean> matched = new IdentityHashMap<>();
            index.forEachOverlapping(low, high, key -> assertNull(matched.put(key, true)));
            int count = 0;
            for (var entry : entries.entrySet()) {
                double[] range = entry.getValue();
                if (range[0] <= high && range[1] >= low) {
                    assertTrue(matched.containsKey(entry.getKey()));
                    count++;
                }
            }
            assertEquals(count, matched.size());
        }
    }
}