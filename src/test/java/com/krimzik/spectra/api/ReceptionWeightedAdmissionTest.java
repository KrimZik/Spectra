package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionWeightedAdmissionTest {
    @Test
    void sharedPairWeightIncludesCopyCost() {
        assertEquals(1200, ReceptionWorkOrder.continuousWeightedPairs(1200, 0));
        assertEquals(2550, ReceptionWorkOrder.continuousWeightedPairs(12000, 10800));
        assertEquals(1, ReceptionWorkOrder.continuousWeightedPairs(1, 1));
        assertEquals(2, ReceptionWorkOrder.continuousWeightedPairs(9, 9));
        assertEquals(1200, ReceptionWorkOrder.continuousWeightedPairs(1200, -1));
        assertEquals(150, ReceptionWorkOrder.continuousWeightedPairs(1200, 1500));
    }

    @Test
    void cheapSharedBatchCannotOverAdmitDistinctReceivers() {
        long workerNanos = 153000000L;
        int scheduled = 12000, shared = 10800;
        long pairCost = ReceptionWorkOrder.INITIAL_CONTINUOUS_PAIR_NANOS;
        long weightedCost = ReceptionWorkOrder.INITIAL_CONTINUOUS_PAIR_NANOS;
        for (int i = 0; i < 64; i++) {
            pairCost = ReceptionWorkOrder.updateContinuousPairNanos(pairCost, workerNanos, scheduled);
            weightedCost = ReceptionWorkOrder.updateContinuousPairNanos(weightedCost, workerNanos, ReceptionWorkOrder.continuousWeightedPairs(scheduled, shared));
        }

        int scheduledLimit = ReceptionWorkOrder.continuousPairLimit(6, pairCost, 16384);
        int weightedLimit = ReceptionWorkOrder.continuousPairLimit(6, weightedCost, 16384);
        assertEquals(16384, scheduledLimit);
        assertEquals(4000, weightedLimit);
        assertTrue(ReceptionWorkOrder.continuousWeightedPairs(12000, 10800) <= weightedLimit);
        assertTrue(ReceptionWorkOrder.continuousWeightedPairs(4800, 0) > weightedLimit);
        assertTrue(ReceptionWorkOrder.continuousWeightedPairs(3600, 0) <= weightedLimit);
    }
    @Test
    void overloadedEstimateCannotPermanentlyDisableReceiverSharing() {
        int limit = ReceptionWorkOrder.continuousPairLimit(6, 200_000L, 16384);
        assertEquals(1200, limit);
        assertTrue(ReceptionWorkOrder.continuousCanAdmit(1200, 1200, 0, 1200, limit, 16384));
        assertTrue(ReceptionWorkOrder.continuousCanAdmit(2400, 1200, 1200, 2400, limit, 16384));
        assertFalse(ReceptionWorkOrder.continuousCanAdmit(3600, 1200, 2400, 3600, limit, 16384));
        assertFalse(ReceptionWorkOrder.continuousCanAdmit(1200, 1200, 0, 0, limit, 16384));
    }

    @Test
    void weightedAdmissionRetainsHardCapacityAndDistinctCost() {
        assertTrue(ReceptionWorkOrder.continuousCanAdmit(1200, 1200, 0, 0, 2400, 16384));
        assertFalse(ReceptionWorkOrder.continuousCanAdmit(2400, 1200, 0, 0, 2400, 16384));
        assertFalse(ReceptionWorkOrder.continuousCanAdmit(2400, 1200, 0, 1200, 2400, 16384));
        assertFalse(ReceptionWorkOrder.continuousCanAdmit(15600, 1200, 14400, 15600, 16384, 16384));
        assertTrue(ReceptionWorkOrder.continuousCanAdmit(0, 20000, 0, 0, 1024, 16384));
    }

    @Test
    void sharedWorkCanRecoverAfterAnExpensiveDistinctBatch() {
        long cost = 200_000L;
        int maximumRows = 0;
        for (int i = 0; i < 64; i++) {
            int rows = 1;
            int shared = 0;
            int limit = ReceptionWorkOrder.continuousPairLimit(6, cost, 16384);
            while (ReceptionWorkOrder.continuousCanAdmit(rows * 1200, 1200, shared, shared + 1200, limit, 16384)) {
                rows++;
                shared += 1200;
            }

            maximumRows = Math.max(maximumRows, rows);
            long workerNanos = 1200L * 140_000L + shared * 3_000L;
            cost = ReceptionWorkOrder.updateContinuousPairNanos(cost, workerNanos, ReceptionWorkOrder.continuousWeightedPairs(rows * 1200, shared));
        }

        assertTrue(maximumRows > 3);
        int distinctLimit = ReceptionWorkOrder.continuousPairLimit(6, 200_000L, 16384);
        assertFalse(ReceptionWorkOrder.continuousCanAdmit(1200, 1200, 0, 0, distinctLimit, 16384));
    }
}
