package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.material.WaveReceptionReflection;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class FrequencySpectralReceptionTest {
    private static final FrequencyMotionSnapshot TX = new FrequencyMotionSnapshot(0, 0, 0, 0, 0, 0);
    private static final FrequencyMotionSnapshot RX = new FrequencyMotionSnapshot(10, 0, 0, 30, 0, 0);
    private static final FrequencySignal SIGNAL = new FrequencySignal(1000, 2, 0.7, 300);
    private static final double DELAY = 10.0 / 300;

    @Test
    void movingReceiverTunesIntoShiftedSignalAndOutOfOriginalBand() {
        var in = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 900, 0, 0, 0.2, DELAY, null, null, 1);
        var out = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 1000, 0, 0, 0.2, DELAY, null, null, 1);
        assertTrue(in.matched());
        assertFalse(out.matched());
        assertEquals(0.2, in.amplitude(), 1e-15);
        assertEquals(900, in.components().getFirst().frequency(), 1e-12);
        double capturePhase = FrequencyMath.phaseAtTick(1000, 123, 0.7, DELAY);
        assertEquals(0.2 * Math.sin(capturePhase), in.sampleAtTick(123), 1e-12);
        assertEquals(FrequencyMath.sampleSine(900, 0.2, capturePhase, 0.037), in.sample(123 / 20.0 + 0.037), 1e-11);
        assertEquals(0.0, out.amplitude(), 0.0);
    }

    @Test
    void solvedDirectFrequencyOverridesStraightLineDoppler() {
        var in = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 950, 0, 0, 0.2, DELAY, 950, null, null, 1, false);
        var out = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 900, 0, 0, 0.2, DELAY, 950, null, null, 1, false);
        assertTrue(in.matched());
        assertFalse(out.matched());
        assertEquals(950, in.components().getFirst().frequency(), 0.0);
        assertEquals(0.2, in.amplitude(), 1.0e-15);
        double phase = FrequencyMath.phaseAtTick(SIGNAL.frequencyHz(), 123, SIGNAL.phaseRadians(), DELAY);
        assertEquals(0.2 * Math.sin(phase), in.sampleAtTick(123), 1.0e-12);
        assertEquals(FrequencyMath.sampleSine(950, 0.2, phase, 0.037), in.sample(123 / 20.0 + 0.037), 1.0e-11);
    }

    @Test
    void broadbandWidthIsShiftedAlongWithCenter() {
        var broadband = new FrequencySignal(1000, 2, 0.7, 300, 100);
        var wave = FrequencySpectralReception.evaluate(broadband, 1, TX, RX, 900, 45, 0, 0.2, DELAY, null, null, 1);
        assertTrue(wave.matched());
        assertEquals(0.5, wave.directPowerFraction(), 1e-12);
        assertEquals(0.2 * Math.sqrt(0.5), wave.amplitude(), 1e-12);
    }

    @Test
    void independentArrivalFrequenciesPreserveCapturePhaseAndBeating() {
        long tick = 123;
        var signal = new FrequencySignal(1000, 2, 0.0, 300);
        var builder = new FrequencySpectralReception.Builder(signal, tick, 1000, 200, 0);
        builder.add(999, 1, 0, 0);
        builder.add(1001, 1, 0, Math.PI);
        var wave = builder.finish(1);
        assertEquals(2, wave.components().size());
        assertEquals(0, wave.amplitude(), 1e-12);
        assertEquals(0, wave.sampleAtTick(tick), 1e-12);
        double elapsed = 0.125;
        double expected = FrequencyMath.sampleSine(999, 1, FrequencyMath.phaseAtTick(1000, tick, 0), elapsed) + FrequencyMath.sampleSine(1001, 1, FrequencyMath.phaseAtTick(1000, tick, Math.PI), elapsed);
        assertEquals(expected, wave.sample(tick / 20.0 + elapsed), 1e-11);
        assertTrue(Math.abs(expected) > 0.5);
    }

    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {}
    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}
    private record Candidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}

    @Test
    void batchOmitsRejectedSlotsAndRetainsShiftedSamplingAndOriginalSignal() {
        var receiver = new Receiver(Vec3.ZERO, 900, 0);
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var accepted = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 900, 0, 0, 0.2, DELAY, null, null, 1);
        var rejected = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 1000, 0, 0, 0.2, DELAY, null, null, 1);
        var batch = new FrequencyReceptionBatch(receiver, 123, Vec3.ZERO, 900, 0, 0, 0, List.of(new Candidate(emitter, SIGNAL, 4), new Candidate(emitter, SIGNAL, 100)), new double[]{99, 0, accepted.amplitude()}, new double[]{99, 0, DELAY}, new double[]{99, rejected.phase(), accepted.phase()}, new FrequencySpectralReception.Wave[]{null, rejected, accepted}, 1);
        assertEquals(1, batch.size());
        assertSame(SIGNAL, batch.signal(0));
        assertEquals(100, batch.distanceSquaredMeters(0), 0);
        assertEquals(accepted.sampleAtTick(123), batch.sampleReceivedAtTick(0, 123), 0);
        assertEquals(1, batch.powerFraction(0), 0);
        assertEquals(0.04, batch.quality().totalPower(), 1e-12);
    }

    @Test
    void rejectedStrongReflectionDoesNotConsumePathBudget() {
        var tx = new WavePathGeometry.Point(-3, 3, 0);
        var rx = new WavePathGeometry.Point(3, 3, 0);
        var n = new WavePathGeometry.Point(0, 1, 0);
        var u = new WavePathGeometry.Point(1, 0, 0);
        var v = new WavePathGeometry.Point(0, 0, 1);
        var strong = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0, 0), n, u, v, 20, 20, 1);
        var weak = new WavePathSolver.Surface(new WavePathGeometry.Point(0, -1, 0), n, u, v, 20, 20, 0.8);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(strong, weak));
        var accepted = new ArrayList<Double>();
        var result = WavePathSolver.evaluatePreparedWithDirectArrival(tx, rx, 1000, 300, 1, 0, 2, surfaces,
                (a,b) -> 1.0, 0, 0, new WavePathSolver.ArrivalConsumer() {
                    @Override public boolean include(int index, double x, double y, double z) { return y < -0.5; }
                    @Override public void accept(int index, double x, double y, double z, double amplitude, double delay, double phase) {
                        accepted.add(y);
                    }
                });
        assertEquals(1, result.paths());
        assertEquals(List.of(-1.0), accepted);
        assertEquals(0.8 / 10.0, result.amplitude(), 1e-12);
    }
    @Test
    void stationarySpectralPathsUseOneGainAndSkipFullyRejectedCarrier() {
        var still = new FrequencyMotionSnapshot(10, 0, 0, 0, 0, 0);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(1, 0, 0), new WavePathGeometry.Point(0, 0, 1), 4, 4, 0.8)));
        var capture = mock(WaveReceptionReflection.Capture.class);
        when(capture.supportsStationarySpectralComponents(surfaces, TX, still)).thenReturn(true);
        doAnswer(invocation -> {
            WaveReceptionReflection.Capture.SpectralComponent consumer = invocation.getArgument(5);
            consumer.accept(SIGNAL.frequencyHz(), 0.1, 0.05, 0.3);
            return null;
        }).when(capture).forEachStationarySpectralComponent(eq(surfaces), eq(TX), eq(still), eq(SIGNAL), eq(8), any());
        var expected = new FrequencySpectralReception.Builder(SIGNAL, 123, 1010, 0, 20, 8);
        double gain = expected.gain(SIGNAL.frequencyHz());
        expected.add(SIGNAL.frequencyHz(), 0.2, DELAY, SIGNAL.phaseRadians());
        expected.add(SIGNAL.frequencyHz(), 0.1, 0.05, 0.3);
        var actual = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, still, 1010, 0, 20, 0.2, DELAY, capture, surfaces, 8);
        assertEquals(expected.finish(gain), actual);
        clearInvocations(capture);
        var rejected = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, still, 1200, 0, 20, 0.2, DELAY, capture, surfaces, 8);
        assertFalse(rejected.matched());
        assertEquals(0.0, rejected.amplitude(), 0.0);
        assertTrue(rejected.components().isEmpty());
        verify(capture, never()).forEachStationarySpectralComponent(any(), any(), any(), any(), anyInt(), any());
    }
    @Test
    void optedInDiffractionUsesSpectralSelectionWithoutRepeatingReflection() {
        var capture = mock(WaveReceptionReflection.Capture.class);
        var surfaces = WavePathSolver.prepareSurfaces(List.of());
        when(capture.diffractionEnabled()).thenReturn(true);
        doAnswer(invocation -> {
            java.util.function.DoublePredicate matches = invocation.getArgument(5);
            WaveReceptionReflection.Capture.SpectralComponent consumer = invocation.getArgument(6);
            assertFalse(matches.test(900));
            assertTrue(matches.test(950));
            consumer.accept(950, 0.1, 0.05, 0.3);
            return true;
        }).when(capture).forEachReceptionDiffractionComponent(eq(TX), eq(RX), eq(SIGNAL), eq(2), eq(true), any(), any());
        var wave = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 950, 0, 0, 0.2, DELAY, 900, capture, surfaces, 2, true);
        assertTrue(wave.matched());
        assertEquals(1, wave.components().size());
        assertEquals(950, wave.components().getFirst().frequency(), 0.0);
        assertEquals(0.1, wave.amplitude(), 1.0e-15);
        verify(capture, never()).forEachJointSpectralComponent(any(), any(), any(), any(), anyInt(), any(), any());
        verify(capture, never()).forEachSpectralComponent(any(), any(), any(), any(), anyInt(), any(), any());
    }

    @Test
    void jointSpectralArrivalCanMatchWhenDirectArrivalIsRejected() {
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(1, 0, 0), new WavePathGeometry.Point(0, 0, 1), 4, 4, 0.8)));
        var capture = mock(WaveReceptionReflection.Capture.class);
        doAnswer(invocation -> {
            java.util.function.DoublePredicate matches = invocation.getArgument(5);
            WaveReceptionReflection.Capture.SpectralComponent consumer = invocation.getArgument(6);
            assertFalse(matches.test(900.0));
            assertTrue(matches.test(950.0));
            consumer.accept(950.0, 0.1, 0.05, 0.3);
            return true;
        }).when(capture).forEachJointSpectralComponent(eq(surfaces), eq(TX), eq(RX), eq(SIGNAL), eq(8), any(), any());
        var wave = FrequencySpectralReception.evaluate(SIGNAL, 123, TX, RX, 950, 0, 0, 0.2, DELAY, 900, capture, surfaces, 8, true);
        assertTrue(wave.matched());
        assertEquals(0.0, wave.directPowerFraction(), 0.0);
        assertEquals(1, wave.components().size());
        assertEquals(950.0, wave.components().getFirst().frequency(), 0.0);
        assertEquals(0.1, wave.amplitude(), 1.0e-12);
        assertEquals(0.1 * Math.sin(FrequencyMath.phaseAtTick(SIGNAL.frequencyHz(), 123, 0.3, 0.05)), wave.sampleAtTick(123), 1.0e-12);
        verify(capture, never()).forEachSpectralComponent(any(), any(), any(), any(), anyInt(), any(), any());
    }

    @Test
    void retainedArrivalsExposeCaptureRelativePhaseAndDelayWithoutNewSearch() {
        long tick = 8_000_000_123L;
        var builder = new FrequencySpectralReception.Builder(SIGNAL, tick, 1000, 200, 0);
        builder.add(999.25, 0.7, 0.035, 0.2);
        builder.add(1001.5, 0.4, 0.061, 0.8);
        var wave = builder.finish(1);
        var receiver = new Receiver(Vec3.ZERO, 1000, 100);
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = new FrequencyReceptionBatch(receiver, 10, Vec3.ZERO, 1000, 200, 0, 0, List.of(new Candidate(emitter, SIGNAL, 100)), new double[]{wave.amplitude()}, new double[]{0.035}, new double[]{wave.phase()}, new FrequencySpectralReception.Wave[]{wave}, 0);
        var snapshot = batch.spectralArrivals(0).orElseThrow();
        assertEquals(tick, snapshot.referenceSimulationTick());
        assertEquals(10, batch.capturedTick());
        assertEquals(2, snapshot.arrivals().size());
        assertEquals(0.035, snapshot.arrivals().getFirst().delaySeconds(), 0.0);
        assertEquals(0.061, snapshot.arrivals().getLast().delaySeconds(), 0.0);
        assertEquals(999.25, snapshot.arrivals().getFirst().frequencyHz(), 0.0);
        assertEquals(0.0, snapshot.arrivals().getFirst().bandwidthHz(), 0.0);
        assertEquals(wave.sampleAtTick(tick), snapshot.sampleRepresentative(0), 1e-12);
        assertEquals(wave.sampleAtTick(tick + 3), snapshot.sampleRepresentative(0.15), 1e-11);
        builder.add(1002, 0.2, 0.02, 0.3);
        assertEquals(2, snapshot.arrivals().size());
        assertEquals(2, wave.components().size());
        var aggregate = new FrequencyReceptionBatch(receiver, 10, Vec3.ZERO, 1000, 200, 0, 0, List.of(new Candidate(emitter, SIGNAL, 100)), new double[]{0.2}, new double[]{DELAY}, 0);
        assertTrue(aggregate.spectralArrivals(0).isEmpty());
    }

    @Test
    void broadbandInspectionIdentifiesRepresentativeCentersAndShiftedWidths() {
        var broadband = new FrequencySignal(1000, 2, 0.7, 300, 100);
        var wave = FrequencySpectralReception.evaluate(broadband, 123, TX, RX, 900, 45, 0, 0.2, DELAY, null, null, 1);
        var snapshot = wave.snapshot(broadband);
        assertTrue(snapshot.broadband());
        assertEquals(90, snapshot.arrivals().getFirst().bandwidthHz(), 1e-12);
        assertEquals(wave.amplitude(), snapshot.receivedAmplitude(), 0.0);
        assertThrows(IllegalStateException.class, () -> snapshot.meanSquare(0, 0.1));
    }

}
