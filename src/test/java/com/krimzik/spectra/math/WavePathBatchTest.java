package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WavePathBatchTest {
    @Test
    void preparedBatchMatchesIndividualSolver() {
        assertEquals(24_576L, WavePathBatchBenchmark.verify());
    }

    @Test
    void regionBatchMatchesUnfilteredBatch() {
        assertEquals(202_800L, WavePathBatchBenchmark.verifyRegions());
    }

    @Test
    void boundedBatchMatchesUnfilteredBatch() {
        assertEquals(202_800L, WavePathBatchBenchmark.verifyBounds());
    }

    @Test
    void adaptiveSelectionPreservesTiesAndFallbacks() {
        WavePathBatchBenchmark.verifyTies();
    }

    @Test
    void phaseReductionMatchesReference() {
        WavePathBatchBenchmark.verifyPhaseReduction();
    }

    @Test
    void profileBatchSolver() throws Exception {
        assumeTrue("1".equals(System.getenv("SPECTRA_WAVE_BATCH_BENCHMARK")));
        WavePathBatchBenchmark.main(new String[0]);
    }
}