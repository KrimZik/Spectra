package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionBudgetWindowTest {
    @Test
    void recordsPeakAndCountsEachOverBudgetTickOnce() {
        var window = new FrequencyEngineDiagnostics.BudgetWindow(100L);
        long budget = 4_000_000L;
        window.record(100L, 9_000_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(101L, 1_000_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(101L, 4_000_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(101L, 4_100_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(101L, 5_100_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(101L, 5_200_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(102L, 4_500_000L, budget, 0L, 0L, 0L, 0L, 0L);
        window.record(103L, 2_000_000L, budget, 0L, 0L, 0L, 0L, 0L);
        assertEquals("activeTicks=3 peakReceptionMainMs=5.200 overEngineBudgetTicks=2 overFiveMsTicks=1", window.summary());
    }

    @Test
    void peakBreakdownAccumulatesWakeupsAndIgnoresWarmup() {
        var window = new FrequencyEngineDiagnostics.BudgetWindow(100L);
        long budget = 4_000_000L;
        window.record(100L, 20_000_000L, budget, 0L, 20_000_000L, 0L, 0L, 0L);
        window.record(101L, 3_000_000L, budget, 1_000_000L, 500_000L, 200_000L, 300_000L, 0L);
        window.record(101L, 7_000_000L, budget, 500_000L, 1_000_000L, 400_000L, 600_000L, 200_000L);
        window.record(102L, 6_000_000L, budget, 0L, 6_000_000L, 0L, 0L, 0L);
        assertEquals("gameTick=101 prepareMs=1.500 snapshotMs=1.500 validationMs=0.600 deliveryMs=0.900 synchronousMs=0.200 otherMs=2.300", window.peakBreakdown());
        assertEquals("activeTicks=2 peakReceptionMainMs=7.000 overEngineBudgetTicks=2 overFiveMsTicks=2", window.summary());
    }

    @Test
    void emptyWindowDoesNotReportWarmupWork() {
        var window = new FrequencyEngineDiagnostics.BudgetWindow(5L);
        window.record(5L, 10_000_000L, 4_000_000L, 0L, 0L, 0L, 0L, 0L);
        assertEquals("activeTicks=0 peakReceptionMainMs=0.000 overEngineBudgetTicks=0 overFiveMsTicks=0", window.summary());
    }
    @Test
    void executionBreakdownSeparatesNestedDispatchAndCpuTime() {
        var window = new FrequencyEngineDiagnostics.BudgetWindow(100L);
        long m = 1_000_000L;
        window.record(101L, 10*m, 4*m, m, m, m, m, 0L, 6*m, m, m, m, 0L, 3*m);
        assertEquals("gameTick=101 dispatchMs=6.000 dispatchOtherMs=2.000 reflectionCaptureMs=1.000 frameCollectMs=1.000 inputBuildMs=1.000 boundsMs=0.000 remainingMs=1.000 cpuMs=3.000 nonCpuMs=7.000", window.peakExecutionBreakdown());
        window.record(101L, 12*m, 4*m, 0L, 0L, 0L, 0L, 0L, m, 0L, 0L, 0L, 0L, -1L);
        assertTrue(window.peakExecutionBreakdown().contains("cpuMs=unavailable nonCpuMs=unavailable"));
        window.record(102L, 13*m, 4*m, 0L, 0L, 0L, 0L, 0L, 2*m, 0L, 0L, 0L, 0L, 4*m);
        assertTrue(window.peakExecutionBreakdown().contains("remainingMs=11.000 cpuMs=4.000 nonCpuMs=9.000"));
    }
}
