package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.TRx.MountedFrequencyEndpoint;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyMountedEndpointTest extends FrequencyEngineFixture {
    private static final Point ZERO = new Point(0.0, 0.0, 0.0), X = new Point(1.0, 0.0, 0.0), Y = new Point(0.0, 1.0, 0.0), Z = new Point(0.0, 0.0, 1.0);
    private static final Point LOCAL = new Point(4.0, 0.0, 0.0);

    private record Transceiver(MountedEndpointState mountedState) implements FrequencyEmitter, FrequencyReceiver, MountedFrequencyEndpoint {
        @Override public FrequencySignal signal() { return new FrequencySignal(440.0, 1.0, 0.0, 343.0); }
        @Override public double tunedFrequencyHz() { return 440.0; }
        @Override public double toleranceHz() { return 1.0; }
    }

    private Entity owner() {
        Entity owner = mock(Entity.class);
        when(owner.level()).thenReturn(level);
        when(owner.position()).thenReturn(Vec3.ZERO);
        return owner;
    }

    private static StructureCoordinateFrame frame(double x, boolean rotated) {
        return new StructureCoordinateFrame(ZERO, new Point(x, 0.0, 0.0), rotated ? Z : X, Y, rotated ? new Point(-1.0, 0.0, 0.0) : Z);
    }

    private MountedEndpointState.Capture capture(Entity owner, double storageX, double worldX, boolean rotated, Point velocity, boolean continuous) {
        return new MountedEndpointState.Capture(owner, frame(storageX, rotated), frame(worldX, rotated), new StructureMotionField(ZERO, velocity, ZERO, ZERO, ZERO), continuous);
    }

    @Test
    void mountedCoordinatesAndMotionAgreeWithExistingRangeQueries() {
        Entity owner = owner();
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(server.getTickCount()).thenReturn(10);
        try (var space = mockStatic(FrequencySpace.class)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> {
                Vec3 p = call.getArgument(1);
                return p.x >= 1_000_000.0 ? new Vec3(p.x - 1_000_000.0 + 10.0, p.y, p.z) : p;
            });
            Transceiver endpoint = new Transceiver(new MountedEndpointState(owner, LOCAL, capture(owner, 1_000_000.0, 10.0, false, ZERO, false)));
            try (var tx = engine.registerMountedEmitter(endpoint); var rx = engine.registerMountedReceiver(endpoint); var sub = engine.subscribeReceiver(endpoint)) {
                assertEquals(1_000_004.0, endpoint.position().x, 0.0);
                assertEquals(14.0, endpoint.motionSnapshot(level).x(), 0.0);
                TestReceiver listener = new TestReceiver(440.0, 1.0);
                List<Double> distances = new ArrayList<>();
                engine.forEachMatchingInRange(listener, 20.0, (emitter, signal, distance) -> distances.add(distance));
                assertEquals(List.of(196.0), distances);
                engine.updateReceiverWorldPosition(endpoint);
                assertEquals(0, engine.pendingReceiverWorldPositionRefreshCount());

                when(server.getTickCount()).thenReturn(11);
                engine.publishMountedEndpoint(endpoint, capture(owner, 1_000_000.0, 10.0, true, new Point(0.0, 0.0, 3.0), true));
                assertEquals(10.0, endpoint.motionSnapshot(level).x(), 0.0);
                assertEquals(4.0, endpoint.motionSnapshot(level).z(), 0.0);
                assertEquals(3.0, endpoint.motionSnapshot(level).vz(), 0.0);
                assertEquals(1, engine.pendingReceiverWorldPositionRefreshCount());
                List<FrequencyReceiver> found = new ArrayList<>();
                engine.forEachSubscribedReceiverInRange(440.0, new Vec3(10.0, 0.0, 4.0), 0.01, found::add);
                assertEquals(List.of(endpoint), found);
                distances.clear();
                engine.forEachMatchingInRange(listener, 20.0, (emitter, signal, distance) -> distances.add(distance));
                assertEquals(List.of(116.0), distances);
                assertEquals(1, engine.processDirtyReceiverWorldPositions(1));
                assertEquals(0, engine.pendingReceiverWorldPositionRefreshCount());

                engine.publishMountedEndpoint(endpoint, capture(owner, 1_000_000.0, 10.0, true, new Point(0.0, 0.0, 7.0), true));
                assertEquals(7.0, endpoint.motionSnapshot(level).vz(), 0.0);
                assertEquals(0, engine.pendingReceiverWorldPositionRefreshCount());
            }
        }
        assertEquals(0, engine.emitterCount());
        assertEquals(0, engine.receiverCount());
        assertEquals(0, engine.subscribedReceiverCount());
    }

    @Test
    void badProjectionAndStaleCaptureDoNotReplacePublishedState() {
        Entity owner = owner();
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(server.getTickCount()).thenReturn(20);
        try (var space = mockWorldSpace(level)) {
            var initial = capture(owner, 10.0, 10.0, false, ZERO, false);
            Transceiver endpoint = new Transceiver(new MountedEndpointState(owner, LOCAL, initial));
            try (var tx = engine.registerMountedEmitter(endpoint)) {
                assertThrows(IllegalArgumentException.class, () -> engine.publishMountedEndpoint(endpoint, capture(owner, 10.0, 100.0, false, ZERO, true)));
                assertThrows(IllegalArgumentException.class, () -> engine.publishMountedEndpoint(endpoint, capture(owner(), 10.0, 10.0, false, ZERO, true)));
                when(server.getTickCount()).thenReturn(21);
                assertThrows(IllegalArgumentException.class, () -> engine.publishMountedEndpoint(endpoint, initial));
                assertEquals(14.0, endpoint.motionSnapshot(level).x(), 0.0);
                var next = capture(owner, 20.0, 20.0, false, ZERO, true);
                engine.forEachMatching(new TestReceiver(440.0, 1.0), (emitter, signal) -> assertThrows(IllegalStateException.class, () -> engine.publishMountedEndpoint(endpoint, next)));
                assertEquals(14.0, endpoint.position().x, 0.0);
                engine.publishMountedEndpoint(endpoint, next);
                assertEquals(24.0, endpoint.motionSnapshot(level).x(), 0.0);
            }
        }
    }

    @Test
    void ownerRemovalCleansBothRolesAndRejectsFurtherPublication() {
        Entity owner = owner();
        try (var space = mockWorldSpace(level)) {
            var initial = capture(owner, 10.0, 10.0, false, ZERO, false);
            Transceiver endpoint = new Transceiver(new MountedEndpointState(owner, LOCAL, initial));
            try (var tx = engine.registerMountedEmitter(endpoint); var rx = engine.registerMountedReceiver(endpoint); var sub = engine.subscribeReceiver(endpoint)) {
                engine.updateReceiverWorldPosition(endpoint);
                engine.onEntityLeave(owner);
                assertEquals(0, engine.emitterCount());
                assertEquals(0, engine.receiverCount());
                assertEquals(0, engine.subscribedReceiverCount());
                assertEquals(0, engine.pendingReceiverWorldPositionRefreshCount());
                assertThrows(IllegalStateException.class, () -> engine.publishMountedEndpoint(endpoint, initial));
                when(owner.isRemoved()).thenReturn(true);
                assertThrows(IllegalStateException.class, () -> engine.registerMountedEmitter(endpoint));
            }
        }
    }
}
