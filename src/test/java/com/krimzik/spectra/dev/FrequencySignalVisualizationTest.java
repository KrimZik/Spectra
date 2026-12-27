package com.krimzik.spectra.dev;

import com.krimzik.spectra.api.FrequencySpace;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.TRx.FrequencyEndpoint;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.material.FrequencyMaterialClassifier;
import com.krimzik.spectra.api.material.FrequencyMaterialRules;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3d;
import com.krimzik.spectra.api.FrequencyEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class FrequencySignalVisualizationTest {
    private static FrequencySignalVisualization.Trace trace(BlockPos pos) {
        var path = new FrequencyEngine.VisualPath(List.of(new Vec3(1, 2, 3), new Vec3(2, 2, 4)), 0.2, 915_000_000.0, 0.01, 0.5);
        var view = new FrequencySignalVisualization.PathView(Vec3.ZERO, new Vec3(5, 2, 8), 0.2, true, List.of(path), 2, "captured [0,0,0 -> 8,8,8] (4 sources) | 6 surfaces");
        return new FrequencySignalVisualization.Trace(pos, 1.0, 915_000_000.0, 20_000.0, 0.5, 0.2, 5.0, 15.0, FrequencySignalVisualization.Status.RECEIVABLE, view);
    }

    @Test
    void selectedReceiverRebindsToNewRegistrationAcrossAssemblyAndDisassembly() {
        var level = mock(ServerLevel.class);
        var engine = mock(FrequencyEngine.class);
        var original = mock(FrequencyReceiver.class);
        var mounted = mock(FrequencyReceiver.class);
        var restored = mock(FrequencyReceiver.class);
        var unrelated = mock(FrequencyReceiver.class);
        var identity = UUID.randomUUID();
        var candidates = new ArrayList<FrequencyEndpoint>();
        when(original.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(1, 64, 1, 0, 0, 0));
        when(mounted.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(2, 64, 1, 1, 0, 0));
        when(restored.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(3, 64, 1, 0, 0, 0));
        when(unrelated.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(1, 64, 1, 0, 0, 0));
        doAnswer(invocation -> {
            Consumer<FrequencyEndpoint> callback = invocation.getArgument(1);
            candidates.forEach(callback);
            return null;
        }).when(engine).forEachVisualEndpoint(eq(true), any());
        try (var api = mockStatic(FrequencyApi.class); var dev = mockStatic(FrequencyDevReceiver.class); var ids = mockStatic(FrequencyDevIdentity.class)) {
            api.when(() -> FrequencyApi.get(level)).thenReturn(engine);
            dev.when(() -> FrequencyDevReceiver.receiverAt(level, BlockPos.ZERO)).thenReturn(original);
            ids.when(() -> FrequencyDevIdentity.id(original)).thenReturn(identity);
            ids.when(() -> FrequencyDevIdentity.id(mounted)).thenReturn(identity);
            ids.when(() -> FrequencyDevIdentity.id(restored)).thenReturn(identity);
            ids.when(() -> FrequencyDevIdentity.id(unrelated)).thenReturn(UUID.randomUUID());
            when(level.getGameTime()).thenReturn(1L);
            when(engine.isVisualEndpointRegistered(original)).thenReturn(true);
            var view = new FrequencySignalVisualization.ViewWatch(null, level, BlockPos.ZERO, false, 0.0);
            assertTrue(view.resolve());
            assertSame(original, view.receiver());
            assertEquals(identity, view.endpointId);
            long revision = view.revision;

            when(level.getGameTime()).thenReturn(2L);
            when(engine.isVisualEndpointRegistered(original)).thenReturn(false);
            candidates.add(unrelated);
            assertFalse(view.resolve());
            assertTrue(view.waiting());
            assertNull(view.receiver());
            assertFalse(view.accepts(revision));

            when(level.getGameTime()).thenReturn(3L);
            candidates.add(mounted);
            when(engine.isVisualEndpointRegistered(mounted)).thenReturn(true);
            assertTrue(view.resolve());
            assertSame(mounted, view.receiver());
            assertFalse(view.waiting());
            assertEquals(new Vec3(2, 64, 1), view.center());

            when(level.getGameTime()).thenReturn(4L);
            when(engine.isVisualEndpointRegistered(mounted)).thenReturn(false);
            candidates.remove(mounted);
            candidates.add(restored);
            when(engine.isVisualEndpointRegistered(restored)).thenReturn(true);
            assertTrue(view.resolve());
            assertSame(restored, view.receiver());
            assertEquals(identity, view.endpointId);
            assertEquals(new Vec3(3, 64, 1), view.center());

            when(level.getGameTime()).thenReturn(5L);
            when(engine.isVisualEndpointRegistered(restored)).thenReturn(false);
            candidates.remove(restored);
            assertFalse(view.resolve());
            assertTrue(view.waiting());
            when(level.getGameTime()).thenReturn(66L);
            assertFalse(view.resolve());
            assertFalse(view.waiting());
        }
    }

    @Test
    void selectedTransmitterRebindsWithoutLosingRangeSignal() {
        var level = mock(ServerLevel.class);
        var engine = mock(FrequencyEngine.class);
        var old = mock(FrequencyEmitter.class);
        var replacement = mock(FrequencyEmitter.class);
        var id = UUID.randomUUID();
        var signal = new FrequencySignal(915_000_127.0, 1.0, 0.0, 299_792_458.0);
        when(old.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(1, 64, 1, 0, 0, 0));
        when(replacement.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(2, 64, 1, 0, 0, 0));
        when(old.signal()).thenReturn(signal);
        when(replacement.signal()).thenReturn(signal);
        when(old.isEmitting()).thenReturn(true);
        when(replacement.isEmitting()).thenReturn(true);
        doAnswer(invocation -> {
            Consumer<FrequencyEndpoint> callback = invocation.getArgument(1);
            callback.accept(replacement);
            return null;
        }).when(engine).forEachVisualEndpoint(eq(false), any());
        try (var api = mockStatic(FrequencyApi.class); var dev = mockStatic(FrequencyDevTransmitter.class); var ids = mockStatic(FrequencyDevIdentity.class)) {
            api.when(() -> FrequencyApi.get(level)).thenReturn(engine);
            dev.when(() -> FrequencyDevTransmitter.emitterAt(level, BlockPos.ZERO)).thenReturn(old);
            ids.when(() -> FrequencyDevIdentity.id(old)).thenReturn(id);
            ids.when(() -> FrequencyDevIdentity.id(replacement)).thenReturn(id);
            when(level.getGameTime()).thenReturn(1L);
            when(engine.isVisualEndpointRegistered(old)).thenReturn(true);
            var view = new FrequencySignalVisualization.ViewWatch(null, level, BlockPos.ZERO, true, 0.01);
            assertTrue(view.resolve());
            assertEquals(signal, view.rangeSignal());
            when(level.getGameTime()).thenReturn(2L);
            when(engine.isVisualEndpointRegistered(old)).thenReturn(false);
            when(engine.isVisualEndpointRegistered(replacement)).thenReturn(true);
            assertTrue(view.resolve());
            assertSame(replacement, view.endpoint);
            assertEquals(signal, view.rangeSignal());
            assertEquals(new Vec3(2, 64, 1), view.center());
        }
    }

    @Test
    void anchorPacketsPreserveMountedOwnerAndLocalPosition() {
        var mounted = new FrequencySignalVisualization.EndpointAnchor(new BlockPos(1, 2, 3), new Vec3(8, 9, 10), 72, UUID.randomUUID(), new Vec3(2.5, 3.5, 4.5));
        var nativeAnchor = new FrequencySignalVisualization.EndpointAnchor(new BlockPos(7, 64, 8), new Vec3(7.5, 64.5, 8.5), -1, null, null);
        assertTrue(mounted.mounted());
        assertFalse(nativeAnchor.mounted());
        var previous = trace(BlockPos.ZERO);
        var source = new FrequencySignalVisualization.Trace(previous.transmitter(), previous.sourceAmplitude(), previous.centerFrequencyHz(), previous.bandwidthHz(), previous.inBandPowerFraction(), previous.amplitude(), previous.distanceMeters(), previous.sinrDb(), previous.status(), previous.pathView(), true, mounted);
        var reply = new FrequencySignalVisualization.Reply(BlockPos.ZERO, FrequencySignalVisualization.OK, 1, 1L, 0, 1, List.of(source), nativeAnchor);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            FrequencySignalVisualization.Reply.CODEC.encode(buffer, reply);
            var decoded = FrequencySignalVisualization.Reply.CODEC.decode(buffer);
            assertEquals(nativeAnchor, decoded.receiverAnchor());
            assertEquals(mounted, decoded.traces().getFirst().anchor());
            assertEquals(source.pathView(), decoded.traces().getFirst().pathView());
            buffer.clear();
            var range = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, new float[FrequencySignalVisualization.RANGE_SEGMENTS], mounted.world(), 0.01, new byte[0], true, mounted);
            FrequencySignalVisualization.RangeReply.CODEC.encode(buffer, range);
            assertEquals(mounted, FrequencySignalVisualization.RangeReply.CODEC.decode(buffer).anchor());
        } finally {
            buffer.release();
        }
    }

    @Test
    void refreshingPathPreservesRawSampleAcrossGeometryChangesAndTimeout() {
        var original = trace(BlockPos.ZERO);
        var emitter = mock(FrequencyEmitter.class);
        var signal = new FrequencySignal(915_000_000.0, 1.0, 0.0, 299_792_458.0);
        var watched = new FrequencySignalVisualization.WatchedTrace(original, emitter, signal, null);
        var refreshing = watched.refreshing();
        assertFalse(original.pathView().refreshing());
        assertTrue(refreshing.trace().pathView().refreshing());
        assertEquals(original.pathView().paths(), refreshing.trace().pathView().paths());
        assertEquals(original.pathView().combinedAmplitude(), refreshing.trace().pathView().combinedAmplitude());
        assertSame(refreshing, refreshing.refreshing());

        var view = new FrequencySignalVisualization.ViewWatch(null, null, BlockPos.ZERO, false, 0.0);
        view.completedPaths = List.of(watched);
        view.pathRequestPending = true;
        long revision = view.revision;
        view.structureChanged(null);
        assertTrue(view.pathRequestPending);
        assertTrue(view.accepts(revision));
        assertTrue(view.geometryDirty);
        view.restartPaths();
        assertFalse(view.pathRequestPending);
        assertFalse(view.accepts(revision));
        assertTrue(view.geometryDirty);
        assertEquals(List.of(watched), view.completedPaths);

        var reply = new FrequencySignalVisualization.Reply(BlockPos.ZERO, FrequencySignalVisualization.REFRESHING, 1, 1L, 0, 1, List.of(refreshing.trace()));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            FrequencySignalVisualization.Reply.CODEC.encode(buffer, reply);
            var decoded = FrequencySignalVisualization.Reply.CODEC.decode(buffer);
            assertEquals(FrequencySignalVisualization.REFRESHING, decoded.error());
            assertEquals(refreshing.trace().pathView(), decoded.traces().getFirst().pathView());
        } finally {
            buffer.release();
        }
    }

    @Test
    void motionRetryKeepsRequestAndTerminalDiscardReleasesIt() {
        var view = new FrequencySignalVisualization.ViewWatch(null, null, BlockPos.ZERO, false, 0.0);
        com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer.Raw raw = batch -> {};
        view.beginPaths(raw);
        view.lastQuery = 20;
        long revision = view.revision;
        view.receptionUnavailable(true);
        assertTrue(view.pathRequestPending);
        assertSame(raw, view.pathConsumer);
        assertTrue(view.accepts(revision));
        assertTrue(view.geometryDirty);
        assertTrue(view.motionDirty);

        view.checkPathWatchdog(120, true);
        assertTrue(view.pathRequestPending);
        assertSame(raw, view.pathConsumer);
        assertTrue(view.accepts(revision));
        assertEquals(120L, view.lastQuery);

        view.receptionUnavailable(false);
        assertFalse(view.pathRequestPending);
        assertNull(view.pathConsumer);
        assertFalse(view.accepts(revision));
        assertEquals(120L, view.lastQuery);
        assertTrue(view.pathRefreshPending);

        var retry = (com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer.Raw) batch -> {};
        view.beginPaths(retry);
        assertSame(retry, view.pathConsumer);
        view.finishPaths();
        assertFalse(view.pathRequestPending);
        assertNull(view.pathConsumer);
    }

    @Test
    void motionChangesOnlyMarkPathsThatHaveMoved() {
        var original = trace(BlockPos.ZERO);
        var emitter = mock(FrequencyEmitter.class);
        var signal = new FrequencySignal(915_000_000.0, 1.0, 0.0, 299_792_458.0);
        var watched = new FrequencySignalVisualization.WatchedTrace(original, emitter, signal, null);
        var source = original.pathView().transmitter();
        var receiver = original.pathView().receiver();
        assertFalse(watched.motionChanged(receiver, source));
        assertTrue(watched.motionChanged(receiver.add(0, 1, 0), source));
        assertTrue(watched.motionChanged(receiver, source.add(1, 0, 0)));
        var refreshing = watched.refreshing();
        assertTrue(refreshing.trace().pathView().refreshing());
        assertEquals(source, refreshing.trace().pathView().transmitter());
        assertEquals(receiver, refreshing.trace().pathView().receiver());
        assertEquals(original.pathView().paths(), refreshing.trace().pathView().paths());
    }

    @Test
    void mountedAimAndRegisteredSceneFreshness() {
        var eye = Vec3.ZERO;
        var look = new Vec3(1, 0, 0);
        assertEquals(5.0, FrequencySignalVisualization.mountedTargetDistance(eye, look, new Vec3(5, 0.5, 0)));
        assertEquals(Double.POSITIVE_INFINITY, FrequencySignalVisualization.mountedTargetDistance(eye, look, new Vec3(5, 1, 0)));
        assertEquals(Double.POSITIVE_INFINITY, FrequencySignalVisualization.mountedTargetDistance(eye, look, new Vec3(9, 0, 0)));
        assertEquals(Double.POSITIVE_INFINITY, FrequencySignalVisualization.mountedTargetDistance(eye, look, new Vec3(-1, 0, 0)));
        var scene = new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(), 1L, true, 2);
        assertEquals("registered-structure-change", scene.changeReason(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(), 2L, true, 2), 0.01));
        assertEquals("propagation-settings", scene.changeReason(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(), 1L, false, 2), 0.01));
        assertEquals("propagation-settings", scene.changeReason(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(), 1L, true, 1), 0.01));
    }

    @Test
    void movingRegisteredRangeRetainsSamplesUntilRefreshed() {
        var level = mock(ServerLevel.class);
        var origin = new Vec3(4, 64, 8);
        var initial = new FrequencySignalVisualization.RangeScene(origin, true, true, true, 1, 4, List.of(), 1L, true, 2);
        var signal = new FrequencySignal(915_000_127.0, 1.0, 0.0, 299_792_458.0);
        var scan = new FrequencySignalVisualization.RangeScan(null, level, BlockPos.ZERO, signal, 0.01, origin, null, true, initial);
        var first = scan.queue.claim();
        assertNotNull(first);
        assertTrue(scan.queue.finish(first));
        scan.acceptSample(first.index, FrequencySignalVisualization.SAMPLE_ABOVE);
        var inFlight = scan.queue.claim();
        var moved = origin.add(2, 0, 3);
        var updated = new FrequencySignalVisualization.RangeScene(moved, true, true, true, 1, 4, List.of(), 2L, true, 2);
        assertTrue(FrequencySignalVisualization.rollingRangeChange(initial.changeReason(updated, 0.01)));
        assertTrue(scan.refreshScene(updated, 0.01, initial.changeReason(updated, 0.01)) > 0);
        assertEquals(moved, scan.origin);
        assertEquals(moved.add(1, 0, 0), scan.targets[0]);
        assertEquals(FrequencySignalVisualization.SAMPLE_ABOVE | FrequencySignalVisualization.SAMPLE_REFRESHING, scan.displaySamples()[0]);
        assertTrue(scan.queue.finish(inFlight));
        assertTrue(scan.queue.refreshing(inFlight.index));
        assertFalse(scan.finished());
        assertFalse(FrequencySignalVisualization.rollingRangeChange("propagation-settings"));
    }

    @Test
    void blockChangesIncludeReflectionPaddingAndShipBounds() {
        Vec3 center = new Vec3(0.5, 64.5, 0.5);
        assertTrue(FrequencySignalVisualization.affectsView(center, 270.5, 64.5, 0.5, 270.5, 64.5, 0.5));
        assertTrue(FrequencySignalVisualization.affectsView(center, 280.0, 64.0, 0.0, 400.0, 70.0, 20.0));
        assertFalse(FrequencySignalVisualization.affectsView(center, 300.0, 64.0, 0.0, 400.0, 70.0, 20.0));
        assertFalse(FrequencySignalVisualization.affectsView(center, 0.0, 400.0, 0.0, 20.0, 410.0, 20.0));
    }

    @Test
    void invalidationRejectsOldCallbacksAndCoalescesEdits() {
        var view = new FrequencySignalVisualization.ViewWatch(null, null, BlockPos.ZERO, false, 0.0);
        long revision = view.revision;
        assertTrue(view.accepts(revision));
        view.invalidate("block-change");
        assertFalse(view.accepts(revision));
        long invalidated = view.revision;
        view.invalidate("chunk-load");
        assertEquals(invalidated, view.revision);
        assertEquals("block-change", view.rebuildReason);
        view.dirty = false;
        assertFalse(view.accepts(revision));
        assertTrue(view.accepts(invalidated));
        view.invalidate("block-change");
        assertFalse(view.accepts(invalidated));
    }

    @Test
    void completedRangeIsReusedUntilSceneChanges() {
        var view = new FrequencySignalVisualization.ViewWatch(null, null, BlockPos.ZERO, true, 0.01);
        var scene = new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of());
        var reply = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, new float[FrequencySignalVisualization.RANGE_SEGMENTS], Vec3.ZERO, 0.01, new byte[0], true);
        assertNull(view.reusableRange(scene));
        view.completedRange = reply;
        view.completedScene = scene;
        assertSame(reply, view.reusableRange(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of())));
        assertNull(view.reusableRange(new FrequencySignalVisualization.RangeScene(new Vec3(1, 0, 0), true, true, true, 1, 4, List.of())));
        assertNull(view.reusableRange(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 2, 4, List.of())));
        assertNull(view.reusableRange(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, false, true, true, 1, 4, List.of())));
        assertNull(view.reusableRange(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, false, 1, 4, List.of())));
        view.invalidate("block-change");
        assertNull(view.reusableRange(scene));
        view.dirty = false;
        assertNull(view.reusableRange(scene));
    }

    @Test
    void cachedRangeIgnoresNumericalPoseJitterButDetectsRealMovement() {
        var ship = mock(SubLevelAccess.class);
        var pose = new Pose3d();
        var bounds = new BoundingBox3d(0, 0, 0, 4, 4, 4);
        var first = new FrequencySignalVisualization.ShipPose(ship, bounds, FrequencySignalVisualization.plotCorners(pose, 0, 0, 0, 3, 3, 3));
        pose.position().set(0.00001, 0, 0);
        var jitter = new FrequencySignalVisualization.ShipPose(ship, bounds, FrequencySignalVisualization.plotCorners(pose, 0, 0, 0, 3, 3, 3));
        double tolerance = FrequencySignalVisualization.rangePoseTolerance(new FrequencySignal(915_000_127.0, 1.0, 0.0, 299_792_458.0));
        assertTrue(first.matches(jitter, tolerance));
        pose.position().set(0.02, 0, 0);
        var moved = new FrequencySignalVisualization.ShipPose(ship, bounds, FrequencySignalVisualization.plotCorners(pose, 0, 0, 0, 3, 3, 3));
        assertFalse(first.matches(moved, tolerance));
        pose.position().set(0, 0, 0);
        pose.orientation().rotationY(0.01);
        var rotated = new FrequencySignalVisualization.ShipPose(ship, bounds, FrequencySignalVisualization.plotCorners(pose, 0, 0, 0, 3, 3, 3));
        assertFalse(first.matches(rotated, tolerance));
        var scene = new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(first));
        assertNull(scene.changeReason(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(jitter)), tolerance));
        assertEquals("ship-motion", scene.changeReason(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of(moved)), tolerance));
        assertEquals("ship-set-change", scene.changeReason(new FrequencySignalVisualization.RangeScene(Vec3.ZERO, true, true, true, 1, 4, List.of()), tolerance));
    }

    @Test
    void plotChangesOnlyIntersectOwnedPlotAndBoundaryHalo() {
        assertTrue(FrequencySignalVisualization.plotIntersects(32_000_000, 32_000_000, 32_000_015, 32_000_015, 32_000_016, 32_000_000, 32_000_031, 32_000_015));
        assertFalse(FrequencySignalVisualization.plotIntersects(32_000_000, 32_000_000, 32_000_015, 32_000_015, 32_000_032, 32_000_000, 32_000_047, 32_000_015));
    }

    @Test
    void identicalMaterialStateChangesDoNotRequireRangeRebuild() {
        BlockState previous = mock(BlockState.class);
        BlockState state = mock(BlockState.class);
        try (var classifier = mockStatic(FrequencyMaterialClassifier.class); var rules = mockStatic(FrequencyMaterialRules.class)) {
            classifier.when(() -> FrequencyMaterialClassifier.classify(previous)).thenReturn(FrequencyMaterialClassifier.STONE);
            classifier.when(() -> FrequencyMaterialClassifier.classify(state)).thenReturn(FrequencyMaterialClassifier.STONE);
            rules.when(() -> FrequencyMaterialRules.decibelsPerMeter(previous)).thenReturn(3.0);
            rules.when(() -> FrequencyMaterialRules.decibelsPerMeter(state)).thenReturn(3.0, 4.0);
            assertTrue(FrequencySignalVisualization.samePropagationMaterial(previous, state));
            assertFalse(FrequencySignalVisualization.samePropagationMaterial(previous, state));
        }
    }

    @Test
    void rangeSamplesCoverNearFieldAndConfiguredOuterRange() {
        assertEquals(1.0, FrequencySignalVisualization.rangeSampleDistance(0));
        assertEquals(8.0, FrequencySignalVisualization.rangeSampleDistance(1));
        assertEquals(256.0, FrequencySignalVisualization.rangeSampleDistance(FrequencySignalVisualization.RANGE_SAMPLES - 1));
    }

    @Test
    void rangeSamplesDoNotTreatUnavailableGeometryAsNoSignal() {
        assertEquals(FrequencySignalVisualization.SAMPLE_ABOVE, FrequencySignalVisualization.classifySample(true, 0.02, 0.01));
        assertEquals(FrequencySignalVisualization.SAMPLE_BELOW, FrequencySignalVisualization.classifySample(true, 0.001, 0.01));
        assertEquals(FrequencySignalVisualization.SAMPLE_UNKNOWN, FrequencySignalVisualization.classifySample(false, 0.02, 0.01));
        assertEquals(FrequencySignalVisualization.SAMPLE_UNKNOWN, FrequencySignalVisualization.classifySample(true, Double.NaN, 0.01));
    }

    @Test
    void rangeReplyCopiesSampleArrays() {
        float[] distances = new float[FrequencySignalVisualization.RANGE_SEGMENTS];
        byte[] samples = new byte[FrequencySignalVisualization.RANGE_SEGMENTS * FrequencySignalVisualization.RANGE_SAMPLES];
        samples[0] = FrequencySignalVisualization.SAMPLE_ABOVE;
        var reply = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, false);
        distances[0] = 8;
        samples[0] = FrequencySignalVisualization.SAMPLE_BELOW;
        assertEquals(0.0f, reply.distances()[0]);
        assertEquals(FrequencySignalVisualization.SAMPLE_ABOVE, reply.samples()[0]);
    }

    @Test
    void rollingRangeReplyDistinguishesRefreshingSamples() {
        float[] distances = new float[FrequencySignalVisualization.RANGE_SEGMENTS];
        byte[] samples = new byte[FrequencySignalVisualization.RANGE_SEGMENTS * FrequencySignalVisualization.RANGE_SAMPLES];
        samples[0] = FrequencySignalVisualization.SAMPLE_ABOVE | FrequencySignalVisualization.SAMPLE_REFRESHING;
        samples[1] = FrequencySignalVisualization.SAMPLE_BELOW | FrequencySignalVisualization.SAMPLE_REFRESHING;
        samples[2] = FrequencySignalVisualization.SAMPLE_UNKNOWN | FrequencySignalVisualization.SAMPLE_REFRESHING;
        samples[3] = FrequencySignalVisualization.SAMPLE_ABOVE;
        var reply = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, false);
        assertFalse(reply.finished());
        assertEquals(FrequencySignalVisualization.SAMPLE_ABOVE, reply.samples()[0] & ~FrequencySignalVisualization.SAMPLE_REFRESHING);
        assertEquals(FrequencySignalVisualization.SAMPLE_REFRESHING, reply.samples()[1] & FrequencySignalVisualization.SAMPLE_REFRESHING);
        assertEquals(0, reply.samples()[3] & FrequencySignalVisualization.SAMPLE_REFRESHING);
        assertThrows(IllegalArgumentException.class, () -> new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, true));
        samples[4] = FrequencySignalVisualization.SAMPLE_REFRESHING;
        assertThrows(IllegalArgumentException.class, () -> new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, false));
    }

    @Test
    void partialRangeReplyExposesMeasuredEnvelopeWithoutWaitingForCompletion() {
        float[] distances = new float[FrequencySignalVisualization.RANGE_SEGMENTS];
        Arrays.fill(distances, -1.0f);
        distances[0] = 8.0f;
        distances[1] = 16.0f;
        distances[3] = 0.0f;
        distances[4] = Float.NaN;
        byte[] samples = new byte[FrequencySignalVisualization.RANGE_SEGMENTS * FrequencySignalVisualization.RANGE_SAMPLES];
        var reply = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, false);
        assertFalse(reply.finished());
        assertEquals(2, reply.envelopeDirections());
        assertTrue(reply.hasEnvelopePoint(0));
        assertTrue(reply.hasEnvelopePoint(1));
        assertFalse(reply.hasEnvelopePoint(2));
        assertFalse(reply.hasEnvelopePoint(3));
        assertFalse(reply.hasEnvelopePoint(4));
    }

    @Test
    void allowsMoreThanTwentySignalTraces() {
        var pos = new BlockPos(0, 64, 0);
        assertEquals(100, new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 100, 1L, 0, 100, Collections.nCopies(100, trace(pos))).traces().size());
    }

    @Test
    void snapshotAndPhysicalPathsAreImmutable() {
        var pos = new BlockPos(3, 70, 8);
        var list = new java.util.ArrayList<>(List.of(trace(pos)));
        var reply = new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 1, 1L, 0, 1, list);
        list.clear();
        assertEquals(1, reply.traces().size());
        assertThrows(UnsupportedOperationException.class, () -> reply.traces().clear());
        assertThrows(UnsupportedOperationException.class, () -> reply.traces().getFirst().pathView().paths().getFirst().points().clear());
    }

    @Test
    void invalidPathPointCountAndPacketOffsetsAreRejected() {
        var pos = new BlockPos(0, 64, 0);
        assertThrows(IllegalArgumentException.class, () -> new FrequencyEngine.VisualPath(Collections.nCopies(FrequencyEngine.VisualPath.MAX_POINTS + 1, Vec3.ZERO), 1.0, 100.0, 0.01, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 2, 1L, 2, 2, List.of(trace(pos))));
        assertEquals(1, new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 2, 1L, 1, 2, List.of(trace(pos))).offset());
    }

    @Test
    void directAndBentArrivalsShareOneStrengthScale() {
        var direct = new FrequencyEngine.VisualPath(List.of(), 0.1, 100.0, 0.01, 0.0);
        var bent = new FrequencyEngine.VisualPath(List.of(new Vec3(1, 1, 1)), 0.4, 100.0, 0.03, 0.0);
        var reflected = new FrequencyEngine.VisualPath(List.of(new Vec3(2, 1, 1), new Vec3(3, 2, 1)), 0.4, 100.0, 0.04, 0.0);
        assertTrue(FrequencySignalVisualization.relativeStrength(direct.amplitude(), 0.4) < FrequencySignalVisualization.relativeStrength(bent.amplitude(), 0.4));
        assertEquals(FrequencySignalVisualization.relativeStrength(bent.amplitude(), 0.4), FrequencySignalVisualization.relativeStrength(reflected.amplitude(), 0.4), 0.0);
        assertEquals(1.0, FrequencySignalVisualization.relativeStrength(0.4, 0.4), 0.0);
        assertEquals(0.0, FrequencySignalVisualization.relativeStrength(Double.NaN, 0.4), 0.0);
    }

    @Test
    void emitterPlotCoordinatesSurviveForClientSideShipProjection() {
        Vec3 plotCenter = new Vec3(32_000_000.5, 72.5, -31_000_000.5);
        assertEquals(new BlockPos(32_000_000, 72, -31_000_001), FrequencySignalVisualization.emitterPlotPos(plotCenter));
    }

    @Test
    void rawViewUsesTheSameTickCadenceRegardlessOfSignalCount() {
        assertEquals(1, FrequencySignalVisualization.refreshInterval(0));
        assertEquals(1, FrequencySignalVisualization.refreshInterval(1));
        assertEquals(1, FrequencySignalVisualization.refreshInterval(4));
        assertEquals(1, FrequencySignalVisualization.refreshInterval(5));
        assertEquals(1, FrequencySignalVisualization.refreshInterval(20));
    }

    @Test
    void sublevelViewerRangeUsesProjectedDistance() {
        Level level = mock(Level.class);
        Vec3 viewer = new Vec3(4.5, 70.5, 4.5);
        BlockPos plot = new BlockPos(32_000_000, 70, 32_000_000);
        Vec3 plotCenter = Vec3.atCenterOf(plot);

        assertTrue(viewer.distanceToSqr(plotCenter) > 256.0 * 256.0);
        try (MockedStatic<FrequencySpace> space = mockStatic(FrequencySpace.class)) {
            space.when(() -> FrequencySpace.distanceSquaredMeters(level, viewer, plotCenter)).thenReturn(4.0, 66_049.0);
            assertTrue(FrequencySignalVisualization.withinViewerRange(level, viewer, plot));
            assertFalse(FrequencySignalVisualization.withinViewerRange(level, viewer, plot));
            space.verify(() -> FrequencySpace.distanceSquaredMeters(level, viewer, plotCenter), times(2));
        }
    }
}