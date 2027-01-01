package com.krimzik.spectra.api;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionPairDiagnosticsTest {
    @Test
    void recordsStagesAndClearsThreadState() {
        var diagnostics = new ReceptionPairDiagnostics();
        var source = new Vec3(1, 2, 3);
        var receiver = new Vec3(4, 5, 6);
        assertNull(ReceptionPairDiagnostics.current());
        try (var timing = diagnostics.begin(12, 2, 10, null, source, receiver, 915e6, 0)) {
            assertSame(timing, ReceptionPairDiagnostics.current());
            assertNull(diagnostics.begin(13, 3, 10, null, source, receiver, 915e6, 0));
            timing.geometry(8000, 40, 2);
            timing.worldEdges(1200);
            timing.localEdges(25);
            timing.localEdges(15);
            timing.obstruction(1);
            timing.jointFallback();
            timing.record(ReceptionPairDiagnostics.Stage.COUPLED_EDGE, System.nanoTime() - 1000);
            timing.completed();
        }
        assertNull(ReceptionPairDiagnostics.current());
        var sample = diagnostics.poll();
        assertNotNull(sample);
        assertSame(source, sample.source());
        assertSame(receiver, sample.receiver());
        assertEquals(12, sample.capturedTick());
        assertEquals(2, sample.pair());
        assertEquals(10, sample.tasks());
        assertEquals(8000, sample.surfaces());
        assertEquals(40, sample.planes());
        assertEquals(1200, sample.worldEdges());
        assertEquals(40, sample.localEdges());
        assertEquals(1, sample.obstruction());
        assertTrue(sample.jointFallback());
        assertTrue(sample.completed());
        assertTrue(sample.nanos(ReceptionPairDiagnostics.Stage.COUPLED_EDGE) >= 1000);
        assertEquals(0L, sample.nanos(ReceptionPairDiagnostics.Stage.REFLECTED_EDGE));
        assertNull(diagnostics.poll());
    }

    @Test
    void recordsDiffractionStagesWithoutDoubleCountingSharedWorkspace() {
        var diagnostics = new ReceptionPairDiagnostics();
        var point = new Vec3(0, 0, 0);
        var stage = ReceptionPairDiagnostics.DiffractionStage.SINGLE;
        try (var timing = diagnostics.begin(10, 1, 2, null, point, point, 915e6, 0)) {
            timing.diffraction(stage, new ReceptionPairDiagnostics.DiffractionCounts(10, 7, 4, 2, 1, 3, 1));
            timing.diffraction(stage, new ReceptionPairDiagnostics.DiffractionCounts(5, 3, 2, 1, 0, 1, 1));
            timing.workspaceStart();
            timing.workspaceDiffraction(ReceptionPairDiagnostics.DiffractionStage.COUPLED, new ReceptionPairDiagnostics.DiffractionCounts(50, 20, 6, 4, 3, 4, 10));
            timing.workspaceDiffraction(ReceptionPairDiagnostics.DiffractionStage.CROSS_FRAME, new ReceptionPairDiagnostics.DiffractionCounts(60, 25, 8, 5, 4, 5, 12));
            timing.workspaceDiffraction(ReceptionPairDiagnostics.DiffractionStage.REFLECTED, new ReceptionPairDiagnostics.DiffractionCounts(90, 35, 13, 8, 5, 7, 15));
            timing.diffractionCacheReplay();
            timing.completed(2);
        }
        var sample = diagnostics.poll();
        assertNotNull(sample);
        assertEquals(new ReceptionPairDiagnostics.DiffractionCounts(15, 10, 6, 3, 1, 4, 2), sample.diffraction(stage));
        assertEquals(new ReceptionPairDiagnostics.DiffractionCounts(50, 20, 6, 4, 3, 4, 10), sample.diffraction(ReceptionPairDiagnostics.DiffractionStage.COUPLED));
        assertEquals(new ReceptionPairDiagnostics.DiffractionCounts(10, 5, 2, 1, 1, 1, 2), sample.diffraction(ReceptionPairDiagnostics.DiffractionStage.CROSS_FRAME));
        assertEquals(new ReceptionPairDiagnostics.DiffractionCounts(30, 10, 5, 3, 1, 2, 3), sample.diffraction(ReceptionPairDiagnostics.DiffractionStage.REFLECTED));
        assertEquals(1, sample.diffractionCacheReplays());
        assertEquals(2, sample.selectedDiffractionPaths());
        try (var timing = diagnostics.begin(11, 1, 2, null, point, point, 915e6, 0)) {
            timing.completed(0);
        }
        sample = diagnostics.poll();
        assertEquals(new ReceptionPairDiagnostics.DiffractionCounts(0, 0, 0, 0, 0, 0, 0), sample.diffraction(stage));
        assertEquals(0, sample.diffractionCacheReplays());
        assertEquals(0, sample.selectedDiffractionPaths());
    }

    @Test
    void threadsPublishIndependentSamples() throws Exception {
        var diagnostics = new ReceptionPairDiagnostics();
        var source = new Vec3(1, 2, 3);
        var receiver = new Vec3(4, 5, 6);
        try (var executor = Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 60; i++) {
                int pair = i;
                executor.submit(() -> {
                    try (var timing = diagnostics.begin(100, pair, 10, null, source, receiver, 915e6, 0)) {
                        timing.geometry(pair, pair + 1, 3);
                    }
                });
            }
            executor.shutdown();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
        var pairs = new HashSet<Integer>();
        ReceptionPairDiagnostics.Sample sample;
        while ((sample = diagnostics.poll()) != null) {
            assertTrue(pairs.add(sample.pair()));
            assertEquals(sample.pair(), sample.surfaces());
            assertEquals(sample.pair() + 1, sample.planes());
            assertFalse(sample.completed());
        }
        assertEquals(60, pairs.size());
        assertEquals(0L, diagnostics.dropped());
    }

    @Test
    void recordingQueueIsBounded() {
        var diagnostics = new ReceptionPairDiagnostics();
        var point = new Vec3(0, 0, 0);
        for (int i = 0; i < 2050; i++) {
            try (var timing = diagnostics.begin(i, 0, 1, null, point, point, 915e6, 0)) {
                timing.completed();
            }
        }
        assertEquals(2L, diagnostics.dropped());
        int count = 0;
        while (diagnostics.poll() != null) count++;
        assertEquals(2048, count);
        assertNull(ReceptionPairDiagnostics.current());
    }
}
